package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.debug.DebuggerServer
import sunsetsatellite.sunlite.lang.*
import sunsetsatellite.sunlite.lang.Type.Companion.BYTE
import sunsetsatellite.sunlite.lang.Type.Companion.STRING
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Path
import java.util.*
import kotlin.collections.filter
import kotlin.io.path.Path
import sunsetsatellite.sunlite.vm.VMExceptions.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream

// todo: more runtime checks
// todo: check that the signature of overridden function has not changed
class VM(val sunlite: Sunlite, val launchArgs: Array<String>) : NativesContainer {

    enum class ThreadState {
        UNINITIALIZED,
        INITIALIZED,
        RUNNING,
        SUSPENDED,
        BREAKPOINT,
        TERMINATED
    }

    @Volatile
    var state: ThreadState = ThreadState.UNINITIALIZED
    @Volatile
    var previousState: ThreadState = ThreadState.UNINITIALIZED

    var name: String = "Main thread"

    var ignoreBreakpoints: Boolean = false
    var breakpointHit: Boolean = false
    var continueExecution: Boolean = false
    var breakpointLine: Int = -1

    var currentException: AnySLValue? = null
    val exceptionStacktrace: Stack<CallFrame> = Stack()

    var classLoader: SLClassInstance? = null
    var exitingValue: AnySLValue? = null
    var yieldValue: AnySLValue? = null

    var currentFrame: CallFrame? = null

    val typeChecker = TypeChecker(sunlite, this)

    //val imports: MutableMap<String, String> = mutableMapOf()
    //val moduleCache: MutableMap<String, SLFunction> = mutableMapOf()
    val classes: MutableMap<String, ClassData> = mutableMapOf()
    val globals: MutableMap<String, AnySLValue> = mutableMapOf()
    val primitiveWrappers: MutableMap<Class<out AnySLValue>, String> = mutableMapOf()

    //val globalProgramData: MutableMap<String, MutableList<Int>> = mutableMapOf()

    var noExceptions: Boolean = false
    var internal: Boolean = false
    var compiled: Boolean = false

    var depth: Int = 0
    var instCounter: BigInteger = BigInteger.ZERO

    var debugger: DebuggerServer? = null

    init {
        globals.clear()
        openUpvalues.clear()
        //globalProgramData.clear()
        /*sunlite.autoImported.forEach { (name, path) ->
            imports[name] = ""
        }*/
        sunlite.natives.registerNatives(this)
        primitiveWrappers[SLString::class.java] = "sunlite::stdlib::string::Strings"
    }

    companion object {
        const val MAX_FRAMES: Int = 255

        val openUpvalues: MutableList<SLUpvalue> = mutableListOf()

        fun arrayOfNils(size: Int): Array<AnySLValue> {
            return Array(size) { SLNil }
        }

        val threads: MutableMap<SLClassInstance, Pair<Thread?, VM>> = mutableMapOf()
    }

    val frameStack: Stack<CallFrame> = Stack()

    fun <E> Stack<E>.peek(i: Int): E {
        val len = this.size

        if (len == 0) throw EmptyStackException()
        return this.elementAt(len - i - 1)
    }


    override fun defineNative(function: SLNativeFunction) {
        globals[function.name] = SLNativeFuncObj(function)
    }

    override fun removeNative(name: String) {
        globals.remove(name)
    }

    override fun getNatives(): Map<String, AnySLValue> {
        return globals
    }

    fun isInitialized(): Boolean {
        return currentFrame != null
    }

    fun run(): AnySLValue {
        if(frameStack.empty() || state == ThreadState.UNINITIALIZED){
            throw VMError("VM uninitialized.")
        }
        if(state == ThreadState.SUSPENDED){
            throw VMError("VM suspended.")
        }
        if(state == ThreadState.TERMINATED){
            return exitingValue ?: SLNil
        }
        var fr = frameStack.peek()
        currentFrame = fr

        while (fr.pc < fr.closure.function.chunk.code.size) {
            val currentLine = fr.closure.function.chunk.debugInfo.lines[fr.pc]
            val currentFile = fr.closure.function.chunk.debugInfo.lineData[currentLine] ?: "<unknown>"

            if(currentLine != breakpointLine){
                breakpointLine = -1
            }

            if (sunlite.breakpoints[currentFile]?.contains(currentLine) == true && !ignoreBreakpoints) {
                if (currentLine != breakpointLine && !breakpointHit) {
                    sunlite.breakpointListeners.forEach { it.breakpointHit(currentLine, currentFile, this) }
                    breakpointHit = true
                    breakpointLine = currentLine
                    if(sunlite.breakpointStrategy == 1) {
                        previousState = state
                        state = ThreadState.BREAKPOINT
                        return SLNil
                    }
                }
                if (breakpointHit && continueExecution) {
                    breakpointHit = false
                    continueExecution = false
                    if(sunlite.breakpointStrategy == 1){
                        state = previousState
                        if(state == ThreadState.SUSPENDED){
                            return SLNil
                        }
                    }
                } else if (breakpointHit) {
                    if(sunlite.breakpointStrategy == 1) {
                        return SLNil
                    }
                    continue
                }
            }
            tick()
            if(state == ThreadState.SUSPENDED){
                return SLNil
            }
            fr = currentFrame!!
            exitingValue?.let {
                if(sunlite.debug){
                    sunlite.printDebug("${if(internal) "Internal exit" else "Exit"} value: $it")
                }
                return it
            }
        }
        return SLNil
    }

    fun tick() {
        try {
            if (currentFrame == null || state == ThreadState.UNINITIALIZED) {
                throw VMError("VM uninitialized.")
            }
            var fr: CallFrame = currentFrame!!
            if (fr.pc < fr.closure.function.chunk.code.size) {
                state = ThreadState.RUNNING
                if (sunlite.bytecodeDebug /*&& !noExceptions*/) {
                    val sb = StringBuilder()
                    if(internal){
                        sb.append("INTERNAL $depth\n")
                    }
                    sb.append("STACK @ ${fr.closure.function.chunk.debugInfo.file}::${fr.closure.function.name}${Type.fromValue(
                        fr.closure.function
                    ).getDescriptor()}: ")
                    for (value in fr.stack) {
                        sb.append("[ ")
                        sb.append(value)
                        sb.append(" ]")
                    }
                    if (fr.stack.isEmpty()) {
                        sb.append("[ ]")
                    }
                    sb.append("\n")
                    sb.append("LOCALS @ ${fr.closure.function.chunk.debugInfo.file}::${fr.closure.function.name}${Type.fromValue(
                        fr.closure.function
                    ).getDescriptor()}: ")
                    for (value in fr.locals) {
                        sb.append("[ ")
                        sb.append(value)
                        sb.append(" ]")
                    }
                    if (fr.locals.isEmpty()) {
                        sb.append("[ ]")
                    }
                    sb.append("\n")
                    Disassembler.disassembleInstruction(sb, fr.closure.function.chunk, fr.pc)
                    sunlite.printDebug(sb.toString())
                }

                instCounter++
                val instruction = readByte(fr)
                when (Opcodes.entries[instruction]) {
                    Opcodes.NOP -> {
                        if(sunlite.debug){
                            fr.pc--
                            sunlite.printWarn("Suspicious instruction at PC: ${String.format("%04d",fr.pc)}.")
                            sunlite.printWarn("Possible instruction corruption detected!")
                            sunlite.printWarn("Reason: NOPs are never emitted by the Sunlite compiler.")
                            sunlite.printWarn(getStacktrace("Stacktrace:"))
                            fr.pc++
                        }
                    }

                    Opcodes.RETURN -> {
                        val value: AnySLValue = fr.pop()
                        val type = Type.fromValue(value.value)
                        val retType = frameStack.peek().closure.function.returnType
                        val modifier = frameStack.peek().closure.function.modifier
                        if(!frameStack.peek().closure.function.name.contains("init") && !modifier.contains(FunctionModifier.CHUNK)){
                            typeChecker.checkType(retType, type, true)
                        }

                        if (frameStack.size == 1) {
                            exitingValue = value
                            return
                        }
                        val frame = frameStack.pop()
                        fr = frameStack.peek()
                        currentFrame = fr
                        if(!modifier.contains(FunctionModifier.CHUNK)){
                            for (i in 0 until (frame.closure.function.arity + 1)) {
                                fr.pop()
                            }
                            fr.push(value)
                        }
                    }

                    Opcodes.CONSTANT -> fr.push(readConstant(fr))
                    Opcodes.NEGATE -> {
                        if (fr.peek() !is SLNumber) {
                            runtimeError(INVALID_ARGUMENTS,"Operand must be a number.")
                            return
                        }
                        fr.push(-(fr.pop() as SLNumber))
                    }

                    Opcodes.ADD -> {
                        if (fr.peek() is SLString && fr.peek(1) is SLString) {
                            val right = fr.pop() as SLString
                            val left = fr.pop() as SLString
                            fr.push(left + right)
                        } else if (fr.peek() is SLNumber && fr.peek(1) is SLNumber) {
                            val right = fr.pop() as SLNumber
                            val left = fr.pop() as SLNumber
                            fr.push(left + right)
                        } else {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be numbers or strings.")
                            return
                        }
                    }

                    Opcodes.SUB -> {
                        if (fr.peek() !is SLNumber || fr.peek(1) !is SLNumber) {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be a number.")
                            return
                        }
                        val right = fr.pop() as SLNumber
                        val left = fr.pop() as SLNumber
                        fr.push(left - right)
                    }

                    Opcodes.MULTIPLY -> {
                        if (fr.peek() !is SLNumber || fr.peek(1) !is SLNumber) {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be a number.")
                            return
                        }
                        val right = fr.pop() as SLNumber
                        val left = fr.pop() as SLNumber
                        fr.push(left * right)
                    }

                    Opcodes.DIVIDE -> {
                        if (fr.peek() !is SLNumber || fr.peek(1) !is SLNumber) {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be a number.")
                            return
                        }
                        val right = fr.pop() as SLNumber
                        val left = fr.pop() as SLNumber
                        fr.push(left / right)
                    }

                    Opcodes.REMAINDER -> {
                        if (fr.peek() !is SLNumber || fr.peek(1) !is SLNumber) {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be a number.")
                            return
                        }
                        val right = fr.pop() as SLNumber
                        val left = fr.pop() as SLNumber
                        fr.push(left % right)
                    }

                    Opcodes.NIL -> fr.push(SLNil)
                    Opcodes.TRUE -> fr.push(SLBool.TRUE)
                    Opcodes.FALSE -> fr.push(SLBool.FALSE)
                    Opcodes.NOT -> fr.push(SLBool.of(isFalse(fr.pop())))
                    Opcodes.EQUAL -> fr.push(SLBool.of(fr.pop() == fr.pop()))
                    Opcodes.GREATER -> {
                        if (fr.peek() is SLNumber && fr.peek(1) is SLNumber) {
                            fr.push(SLBool.of((fr.pop() as SLNumber) < (fr.pop() as SLNumber)))
                        } else if(fr.peek() is SLString && fr.peek(1) is SLString){
                            fr.push(SLBool.of((fr.pop() as SLString).value < (fr.pop() as SLString).value))
                        } else {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be numbers or strings.")
                            return
                        }
                    }

                    Opcodes.LESS -> {
                        if (fr.peek() is SLNumber && fr.peek(1) is SLNumber) {
                            fr.push(SLBool.of((fr.pop() as SLNumber) > (fr.pop() as SLNumber)))
                        } else if(fr.peek() is SLString && fr.peek(1) is SLString){
                            fr.push(SLBool.of((fr.pop() as SLString).value > (fr.pop() as SLString).value))
                        } else {
                            runtimeError(INVALID_ARGUMENTS,"Operands must be numbers or strings.")
                            return
                        }
                    }

                    Opcodes.PRINT -> println(fr.pop())
                    Opcodes.POP -> fr.pop()
                    Opcodes.DEF_GLOBAL -> {
                        val constant = readConstant(fr) as SLString
                        globals[constant.value] = fr.pop()
                    }

                    Opcodes.SET_GLOBAL -> {
                        val constant = readConstant(fr) as SLString
                        if (!globals.containsKey(constant.value)) {
                            runtimeError(UNDEFINED_VALUE,"Undefined global variable '${constant.value}'.")
                            return
                        }
                        globals[constant.value] = fr.peek()
                    }

                    Opcodes.GET_GLOBAL -> {
                        val constant = readConstant(fr) as SLString
                        if (!globals.containsKey(constant.value)) {
                            if(findClass(constant.value) == null){
                                runtimeError(UNDEFINED_VALUE,"Undefined global variable '${constant.value}'.")
                                return
                            }
                            fr.pc -= 3
                            return
                        }
                        fr.push(globals[constant.value]!!)
                    }

                    Opcodes.SET_LOCAL -> fr.locals[readShort(fr)] = fr.peek()
                    Opcodes.GET_LOCAL -> fr.push(fr.locals[readShort(fr)])
                    Opcodes.JUMP_IF_FALSE -> {
                        val short = readShort(fr)
                        if (isFalse(fr.peek())) {
                            fr.pc += short
                        }
                    }

                    Opcodes.JUMP -> {
                        val short = readShort(fr)
                        fr.pc += short
                    }

                    Opcodes.LOOP -> {
                        val short = readShort(fr)
                        fr.pc -= short
                    }

                    Opcodes.CALL -> {
                        val safe: Boolean = (fr.pop() as SLBool).value
                        var argCount: Int = readByte(fr)
                        val typeArgCount: Int = readByte(fr)
                        var func = fr.peek(argCount + typeArgCount)
                        if (func is SLString || func is SLArrayObj) {
                            argCount++
                            func = fr.peek(argCount + typeArgCount)
                        }
                        if(func is SLNil && safe) {
                            fr.pop()
                            for (i in 0 until argCount) {
                                fr.pop()
                            }
                            fr.push(SLNil)
                            return
                        }
                        if (!callValue(func, argCount, typeArgCount)) {
                            return
                        }
                        fr = frameStack.peek()
                        currentFrame = fr
                    }

                    Opcodes.CLOSURE -> {
                        val constant = readConstant(fr) as SLFuncObj
                        val closure = SLClosure(constant.value)
                        fr.push(SLClosureObj(closure))
                        for (i in 0 until closure.upvalues.size) {
                            val isLocal: Int = readByte(fr)
                            val index: Int = readShort(fr)
                            if (isLocal == 1) {
                                closure.upvalues[i] = captureUpvalue(fr, index)
                            } else {
                                closure.upvalues[i] = fr.closure.upvalues[index]
                            }
                        }
                    }

                    Opcodes.GET_UPVALUE -> {
                        val slot = readShort(fr)
                        val closedValue = fr.closure.upvalues[slot]?.closedValue
                        if(closedValue == null){
                            throw VMError("Tried to get undefined upvalue in slot ${slot}.")
                        }
                        fr.push(closedValue)
                    }

                    Opcodes.SET_UPVALUE -> {
                        val slot = readShort(fr)
                        fr.closure.upvalues[slot]?.closedValue = fr.peek(0)
                    }

                    Opcodes.CLASS -> {
                        val constant = readConstant(fr) as SLString
                        val isInterface = fr.pop() as SLBool
                        val isAbstract = fr.pop() as SLBool
                        val isSealed = fr.pop() as SLBool
                        val isEnum = fr.pop() as SLBool
                        fr.push(
                            SLClassObj(
                                SLClass(
                                    constant.value,
                                    mutableMapOf(),
                                    mutableMapOf(),
                                    mutableMapOf(),
                                    mutableMapOf(),
                                    isAbstract.value,
                                    isInterface.value,
                                    isSealed.value,
                                    isEnum.value
                                )
                            )
                        )
                    }

                    Opcodes.SET_PROP -> {
                        if (fr.peek(1) !is SLClassInstanceObj && fr.peek(1) !is SLClassObj) {
                            val name = readString(fr).value
                            runtimeError(INVALID_OPERATION,"Only classes or class instances have properties (tried to set '$name' on ${fr.peek(1)}).")
                            return
                        }
                        if (fr.peek(1) is SLClassObj) {
                            val clazz = (fr.peek(1) as SLClassObj).value
                            val name = readString(fr).value
                            val value = fr.pop()
                            typeChecker.checkType(
                                clazz.staticFields[name]!!.type,
                                Type.fromValue(value.value),
                                true
                            )
                            clazz.staticFields[name]!!.value = value
                            fr.pop()
                            fr.push(value)
                        } else {
                            val instance = (fr.peek(1) as SLClassInstanceObj).value
                            val name = readString(fr).value
                            val value = fr.pop()
                            if(instance.fields.containsKey(name)){
                                typeChecker.checkType(
                                    instance.fields[name]!!.type,
                                    Type.fromValue(value.value),
                                    true
                                )
                                instance.fields[name]!!.value = value
                                fr.pop()
                                fr.push(value)
                            } else if(instance.clazz.staticFields.containsKey(name)){
                                typeChecker.checkType(
                                    instance.clazz.staticFields[name]!!.type,
                                    Type.fromValue(value.value),
                                    true
                                )
                                instance.clazz.staticFields[name]!!.value = value
                                fr.pop()
                                fr.push(value)
                            } else {
                                runtimeError(UNDEFINED_VALUE,"Undefined property '$name'.")
                                return
                            }
                        }
                    }

                    Opcodes.GET_PROP -> {
                        val pc = fr.pc
                        val safe = (fr.pop() as SLBool).value
                        val arg = fr.peek(0)
                        if (arg !is SLClassInstanceObj && arg !is SLClassObj && arg !is SLArrayObj /*&& arg !is SLModuleObj*/) {
                            if (!(primitiveWrappers.containsKey(arg.javaClass))) {
                                if(safe && arg is SLNil){
                                    readString(fr).value
                                    fr.pop()
                                    fr.push(SLNil)
                                    return
                                }
                                val name = readString(fr).value
                                runtimeError(INVALID_OPERATION,"Only classes or class instances have properties (tried to get '$name' from $arg).")
                                return
                            }
                        }
                        /*if(arg is SLModuleObj){
                            val module = arg.value
                            val name = readString(fr).value
                            val result = module.findModule(name)
                            if(result == null){
                                runtimeError("Undefined property '$name'.")
                                return
                            }
                            fr.pop()
                            fr.push(result)
                        }*/
                        if (arg is SLClassObj) {
                            val clazz = arg.value
                            val name = readString(fr).value
                            val modifier = clazz.methods[name]?.value?.function?.modifier
                            if (clazz.staticFields.containsKey(name)) {
                                fr.pop()
                                fr.push(clazz.staticFields[name]!!.value)
                            } else if (modifier?.contains(FunctionModifier.STATIC) == true && modifier.contains(FunctionModifier.NATIVE)
                                && bindMethod(fr, clazz, name)
                            ) { } else if (clazz.methods.containsKey(name) && modifier?.contains(FunctionModifier.STATIC) == true) {
                                fr.pop()
                                fr.push(clazz.methods[name]!!)
                            } else {
                                runtimeError(UNDEFINED_VALUE,"Undefined static property '$name'.")
                                return
                            }
                        } else if (arg is SLClassInstanceObj) {
                            val instance = arg.value
                            val name = readString(fr).value
                            if (instance.fields.containsKey(name)) {
                                fr.pop()
                                fr.push(instance.fields[name]!!.value)
                            } else if (instance.clazz.staticFields.containsKey(name)) {
                                fr.pop()
                                fr.push(instance.clazz.staticFields[name]!!.value)
                            } else if (bindMethod(fr, instance.clazz, name)) {

                            } else {
                                val modifier = instance.clazz.methods[name]?.value?.function?.modifier
                                val clazz = instance.clazz
                                if (modifier?.contains(FunctionModifier.STATIC) == true && modifier.contains(FunctionModifier.NATIVE)
                                    && bindMethod(fr, clazz, name)
                                ) {  } else if (clazz.methods.containsKey(name) && modifier?.contains(FunctionModifier.STATIC) == true) {
                                    fr.pop()
                                    fr.push(clazz.methods[name]!!)
                                } else {
                                    runtimeError(UNDEFINED_VALUE,"Undefined property '$name'.")
                                    return
                                }
                            }
                        } else if (arg is SLArrayObj) {
                            val instance = arg.value
                            val name = readString(fr).value
                            if (globals.containsKey("sunlite::stdlib::array::Arrays")) {
                                val clazz = globals["sunlite::stdlib::array::Arrays"]!!.value as SLClass
                                if (!clazz.methods.containsKey(name)) {
                                    runtimeError(UNDEFINED_VALUE,"Undefined property '$name'.")
                                    return
                                }
                                fr.pop()
                                val closure = clazz.methods[name]!!
                                fr.push(closure)
                                fr.push(SLArrayObj(instance))
                            } else {
                                if(findClass("sunlite::stdlib::array::Arrays") == null){
                                    throw VMError("Cannot find internal stdlib class 'Arrays'.")
                                }
                                fr.push(SLBool.of(safe))
                                fr.pc = pc - 1
                                return
                            }
                        } else if (primitiveWrappers.containsKey(arg.javaClass)) {
                            val wrapperClassName = primitiveWrappers[arg.javaClass]!!
                            val name = readString(fr).value
                            if (globals.containsKey("${wrapperClassName}#${name}")) {
                                fr.pop()
                                fr.push(globals["${wrapperClassName}#${name}"]!!)
                                fr.push(arg)
                            } else {
                                runtimeError(UNDEFINED_VALUE,"Undefined property '$name'.")
                                return
                            }
                        }
                    }

                    Opcodes.ARRAY_GET -> {
                        if (fr.peek(0) !is SLArrayObj &&
                            fr.peek(0) !is SLTableObj &&
                            fr.peek(0) !is SLTupleObj &&
                            fr.peek(0) !is SLString) {
                            runtimeError(INVALID_OPERATION,"Only arrays, tables, tuples and strings support getting with the indexing operator.")
                            return
                        }
                        if(fr.peek(0) is SLString){
                            val s = (fr.pop() as SLString).value
                            val index = fr.pop()
                            if (index !is SLNumber || !index.isInteger()) {
                                runtimeError(INVALID_ARGUMENTS,"String index must be an integer.")
                                return
                            }
                            fr.push(SLString(s[index.value.toInt()].toString()))
                        } else if (fr.peek(0) is SLArrayObj) {
                            val arr = (fr.pop() as SLArrayObj).value
                            val index = fr.pop()
                            if (index !is SLNumber || !index.isInteger()) {
                                runtimeError(INVALID_ARGUMENTS,"Array index must be an integer.")
                                return
                            }
                            fr.push(arr.get(index.value.toInt()))
                        } else if(fr.peek(0) is SLTupleObj){
                            val arr = (fr.pop() as SLTupleObj).value
                            val index = fr.pop()
                            if (index !is SLNumber || !index.isInteger()) {
                                runtimeError(INVALID_ARGUMENTS,"Tuple index must be an integer.")
                                return
                            }
                            fr.push(arr.get(index.value.toInt()))
                        } else {
                            val arr = (fr.pop() as SLTableObj).value
                            val index = fr.pop()
                            fr.push(arr.get(index))
                        }

                    }

                    Opcodes.ARRAY_SET -> {
                        if (fr.peek(0) !is SLArrayObj && fr.peek(0) !is SLTableObj && fr.peek(0) !is SLTupleObj) {
                            runtimeError(INVALID_OPERATION,"Only arrays, tables and tuples support setting with the indexing operator.")
                            return
                        }
                        if (fr.peek(0) is SLArrayObj) {
                            val arr = (fr.pop() as SLArrayObj).value
                            val index = fr.pop()
                            val value = fr.pop()
                            if (index !is SLNumber || !index.isInteger()) {
                                runtimeError(INVALID_ARGUMENTS,"Array index must be an integer.")
                                return
                            }
                            arr.set(index.value.toInt(), value)
                            fr.push(value)
                        } else if (fr.peek(0) is SLTupleObj) {
                            val arr = (fr.pop() as SLTupleObj).value
                            val index = fr.pop()
                            val value = fr.pop()
                            if (index !is SLNumber || !index.isInteger()) {
                                runtimeError(INVALID_ARGUMENTS,"Tuple index must be an integer.")
                                return
                            }
                            arr.set(index.value.toInt(), value)
                            fr.push(value)
                        } else {
                            val arr = (fr.pop() as SLTableObj).value
                            val index = fr.pop()
                            val value = fr.pop()
                            arr.set(index, value)
                            fr.push(value)
                        }
                    }

                    Opcodes.METHOD -> {
                        defineMethod(fr, readString(fr).value)
                    }

                    Opcodes.FIELD -> {
                        defineField(fr, readString(fr).value)
                    }

                    Opcodes.STATIC_FIELD -> {
                        defineStaticField(fr, readString(fr).value)
                    }

                    Opcodes.INIT_FIELD -> {
                        initField(fr, readString(fr).value)
                    }

                    Opcodes.INIT_STATIC_FIELD -> {
                        initStaticField(fr, readString(fr).value)
                    }

                    Opcodes.LOCK -> {
                        val clazz = (fr.peek(0) as SLClassObj).value
                        if(clazz.isLocked){
                            runtimeError(INVALID_OPERATION,"Class '${clazz.name}' already locked.")
                            return
                        }
                        clazz.isLocked = true
                    }

                    Opcodes.TYPE_PARAM -> {
                        defineTypeParam(fr, readString(fr).value)
                    }

                    Opcodes.INHERIT -> {
                        val superclass = fr.peek(1)

                        if (superclass !is SLClassObj) {
                            runtimeError(INVALID_OPERATION,"Superclass must be a class.")
                            return
                        }

                        val subclass = fr.peek(0)

                        if (subclass !is SLClassObj) {
                            runtimeError(INVALID_OPERATION,"Only classes support inheritance.")
                            return
                        }
                        if(superclass.value.isSealed){
                            runtimeError(INVALID_OPERATION,"Cannot extend sealed class '${subclass.value.name}'.")
                            return
                        }
                        if(superclass.value.isEnum){
                            runtimeError(INVALID_OPERATION,"Cannot extend enum '${subclass.value.name}'.")
                            return
                        }
                        subclass.value.methods.putAll(superclass.value.methods)
                        subclass.value.fieldDefaults.putAll(superclass.value.fieldDefaults)
                        fr.pop()
                        fr.pop()
                    }

                    Opcodes.GET_SUPER -> {
                        val name = readString(fr)
                        val superclass = fr.pop()

                        if (superclass !is SLClassObj) {
                            runtimeError(INVALID_OPERATION,"Superclass must be a class, got ${superclass} instead.")
                            return
                        }

                        if (!bindMethod(fr, superclass.value, name.value)) {
                            runtimeError(INVALID_OPERATION,"Cannot bind method '${name.value}' to class '$superclass'.")
                            return
                        }

                    }

                    Opcodes.THROW -> {
                        throwException(frameStack.size - 1, fr.pop() as SLClassInstanceObj)
                        fr = frameStack.peek()
                        currentFrame = fr
                    }

                    Opcodes.CHECK -> {
                        val type = readConstant(fr) as SLType
                        val checking = fr.pop()
                        val checkingType = Type.fromValue(checking.value)
                        fr.push(SLBool.of(Type.contains(type.value, checkingType, this, this.sunlite)))
                    }

                    Opcodes.CAST -> {
                        val type = readConstant(fr) as SLType
                        val checking = fr.pop()
                        val checkingType = Type.fromValue(checking.value)
                        if (checking is SLNumber<*>) {
                            fr.push(checking.cast(type.value))
                        } else {
                            fr.push(checking)
                        }
                        //fr.push(SLBool.of(Type.contains(type.value, checkingType, sunlite)))
                    }

	                Opcodes.SWAP -> {
                        val v1 = fr.pop()
                        val v2 = fr.pop()
                        fr.push(v1)
                        fr.push(v2)
                    }

                    Opcodes.IMPORT -> {
                        val name = (readConstant(fr) as SLString).value
                        val location = (fr.peek() as SLString).value
                        //imports[name] = location
                        fr.pop()
                    }
                }
            } else {
                currentFrame = null
            }
        } catch (e: UnhandledException) {
            if (sunlite.tickMode) {
                printStacktrace("${e.message}")
                return
            } else {
                throw e
            }
        } catch (e: Exception) {
            if (sunlite.tickMode) {
                runtimeError(UNKNOWN,"InternalError: $e") //todo: should this be here?
                if (sunlite.stacktrace) {
                    e.printStackTrace()
                }
                return
            } else {
                //printStacktrace("InternalError: $e")
                throw e
            }
        }
    }

    fun yield(value: AnySLValue){
        if(state != ThreadState.RUNNING){
            return
        }
        //if(sunlite.debug){
        //    if(sunlite.stacktrace){
        //        sunlite.printDebug()
        //        sunlite.printDebug(getStacktrace("Thread '$name' suspended with value: $value"))
        //        //Thread.currentThread().stackTrace.forEach { sunlite.printDebug(it.toString()) }
        //    } else {
        //        sunlite.printDebug("Thread '$name' suspended with value: $value")
        //    }
        //
        //}
        state = ThreadState.SUSPENDED
        yieldValue = value
    }

    fun resume(value: AnySLValue): AnySLValue? {
	    if (state != ThreadState.SUSPENDED) {
            return null
        }
	    state = ThreadState.RUNNING
        //if(sunlite.debug){
        //    if(sunlite.stacktrace){
        //        sunlite.printDebug()
        //        sunlite.printDebug(getStacktrace("Thread '$name' resumed with values: $yieldValue, $value"))
        //        //Thread.currentThread().stackTrace.forEach { sunlite.printDebug(it.toString()) }
        //    } else {
        //        sunlite.printDebug("Thread '$name' resumed with values: $yieldValue, $value")
        //    }
        //}
        frameStack.peek().pop()
        val tuple = SLTuple(this, listOf(Type.fromValue(yieldValue?.value), Type.fromValue(value)))
        tuple.overwrite(arrayOf(yieldValue ?: SLNil, value))
        frameStack.peek().push(SLTupleObj(tuple))
        val v = yieldValue
        yieldValue = null
        return v
    }

    private fun readString(fr: CallFrame) = readConstant(fr) as SLString
    private fun readConstant(fr: CallFrame) = fr.closure.function.chunk.constants[readShort(fr)]

    private fun captureUpvalue(fr: CallFrame, index: Int): SLUpvalue {
        val value = fr.locals[index]
        val found = openUpvalues.find { it.closedValue == value }

        if (found != null) {
            return found
        }

        val upvalue = SLUpvalue(value)
        openUpvalues.add(upvalue)
        return upvalue
    }

    private fun defineMethod(fr: CallFrame, name: String) {
        val method = fr.peek(0) as SLClosureObj
        val clazz = (fr.peek(1) as SLClassObj).value
        val function = method.value.function
        function.belongsTo = clazz.name
        if (!function.modifier.contains(FunctionModifier.ABSTRACT) && clazz.isInterface) {
            runtimeError(INVALID_OPERATION,"Attempted to define a non-abstract method '$method' on interface '$clazz'.")
            fr.pop()
            return
        }
        if (function.modifier.contains(FunctionModifier.ABSTRACT) && !clazz.isInterface && !clazz.isAbstract) {
            runtimeError(INVALID_OPERATION,"Attempted to define a abstract method '$method' on non-abstract class '$clazz'.")
            fr.pop()
            return
        }
        clazz.methods[name] = method
        fr.pop()
    }

    private fun reifyFunction(function: SLFunction, typeParams: List<Param>): SLFunction {
        /*val reifiedParams = function.params.map { param ->
            if(!param.type.getDescriptor().contains("G")){
                return@map param
            }
            if (param.type is Type.Reference) {
                val o = object {
                    val primitive = param.type.type
                    val ref = param.type.ref
                    var params = param.type.params
                    var returnType = param.type.returnType
                    val typeParams = mutableListOf(*param.type.typeParams.toTypedArray())
                }
                o.params = o.params.map { refParam ->
                    if (refParam.type is Type.Parameter) {
                        typeParams.find { it.token.lexeme == refParam.type.name.lexeme }?.let {
                            return@map Param(refParam.token, it.type)
                        }
                    }
                    return@map refParam
                }
                o.returnType = o.returnType.let { type ->
                    if (type is Type.Parameter) {
                        val found = typeParams.find { it.token.lexeme == type.name.lexeme }?.let {
                            return@let it.type
                        }
                        return@let found ?: type
                    }
                    return@let type
                }
                return@map Param(param.token, Type.Reference(o.primitive, o.ref, o.returnType, o.params, o.typeParams))
            }
            return@map param
        }
        val reifiedReturnType = function.returnType.let { type ->
            if (type is Type.Parameter) {
                return@let typeParams.find { it.token.lexeme == type.name.lexeme }?.let {
                    return@let it.type
                } ?: type
            } else if(type is Type.Reference){
                val o = object {
                    val primitive = type.type
                    val ref = type.ref
                    var params = type.params
                    var returnType = type.returnType
                    var typeParams = listOf(*type.typeParams.toTypedArray())
                }
                o.params = o.params.map { refParam ->
                    if (refParam.type is Type.Parameter) {
                        typeParams.find { it.token.lexeme == refParam.type.name.lexeme }?.let {
                            return@map Param(refParam.token, it.type)
                        }
                    }
                    return@map refParam
                }
                o.typeParams = o.typeParams.map { refParam ->
                    if (refParam.type is Type.Parameter) {
                        typeParams.find { it.token.lexeme == refParam.type.name.lexeme }?.let {
                            return@map Param(refParam.token, it.type)
                        }
                    }
                    return@map refParam
                }
                o.returnType = o.returnType.let { type ->
                    if (type is Type.Parameter) {
                        val found = typeParams.find { it.token.lexeme == type.name.lexeme }?.let {
                            return@let it.type
                        }
                        return@let found ?: type
                    }
                    return@let type
                }
                var reference = Type.Reference(o.primitive, o.ref, o.returnType, o.params, o.typeParams)
                if(reference.type == PrimitiveType.OBJECT){
                    reference = Type.Reference(o.primitive, o.ref, reference, o.params, o.typeParams)
                }
                return@let reference
            }
            return@let type
        }
        val addedTypeParams = mutableSetOf<Param>()
        addedTypeParams.addAll(function.typeParams)
        //addedTypeParams.addAll(typeParams)
        val function = SLFunction(
            function.name,
            reifiedReturnType,
            reifiedParams,
            addedTypeParams.toList(),
            function.chunk,
            function.arity,
            function.upvalueCount,
            function.localsCount,
            function.modifier
        )*/
        return function
    }

    private fun defineField(fr: CallFrame, name: String) {
        val type = fr.peek(0) as SLType
        //val value = fr.peek(1)
        val clazz = (fr.peek(1) as SLClassObj).value
        clazz.fieldDefaults[name] = SLField(type.value, SLUninitialized)
        fr.pop()
    }

    private fun defineStaticField(fr: CallFrame, name: String) {
        val type = fr.peek(0) as SLType
        //val value = fr.peek(1)
        val clazz = (fr.peek(1) as SLClassObj).value
        clazz.staticFields[name] = SLField(type.value, SLUninitialized)
        fr.pop()
    }

    private fun initField(fr: CallFrame, name: String) {
        val value = fr.peek(0)
        val clazz = (fr.peek(1) as SLClassInstanceObj).value
        if(clazz.fields[name]!!.value is SLUninitialized){
            clazz.fields[name]!!.value = value
        } else {
            runtimeError(INVALID_OPERATION,"Field '$name' already initialized.")
            return
        }
        fr.pop()
    }

    private fun initStaticField(fr: CallFrame, name: String) {
        val value = fr.peek(0)
        val clazz = (fr.peek(1) as SLClassObj).value
        if(clazz.staticFields[name]!!.value is SLUninitialized){
            clazz.staticFields[name]!!.value = value
            if(clazz.isEnum && value is SLClassInstanceObj && value.value.clazz.name == clazz.name){
	            clazz.staticFields.keys.indexOf(name).let {
                    value.value.fields["ordinal"] = SLField(Type.INT, SLInt(it))
	            }
                value.value.fields["name"] = SLField(Type.STRING, SLString(name))
            }
        } else {
            runtimeError(INVALID_OPERATION,"Static field '$name' already initialized.")
            return
        }
        fr.pop()
    }

    private fun defineTypeParam(fr: CallFrame, name: String) {
        val type = fr.peek(0) as SLType
        val clazz = (fr.peek(1) as SLClassObj).value
        clazz.typeParams[name] = type.value
        fr.pop()
    }

    private fun bindMethod(fr: CallFrame, clazz: SLClass, name: String): Boolean {
        if (!clazz.methods.containsKey(name)) {
            //runtimeError(NO_METHOD,"Method '$name' not found in class '${clazz.name}'.")
            return false
        }
        val receiver = fr.peek(0)
        var method = clazz.methods[name]!!.value

        if(receiver is SLClassInstanceObj){
            val typeParams = receiver.value.typeParams.map { Param(Token.identifier(it.key), it.value) }.toMutableList()
            method = SLClosure(reifyFunction(method.function, typeParams), method.upvalues)
        }

        val bound = SLBoundMethodObj(
            SLBoundMethod(
                method, receiver
            )
        )
        fr.pop()
        fr.push(bound)
        return true
    }

    private fun callValue(callee: SLValue<*>, argCount: Int, typeArgCount: Int): Boolean {
        if (callee.isObj()) {
            when (callee.value) {
                is SLClosure -> {
                    return call(callee as SLClosureObj, argCount, typeArgCount)
                }

                is SLNativeFunction -> {
                    return callNative(callee as SLNativeFuncObj, argCount, typeArgCount)
                }

                is SLClass -> {
                    return callConstructor(callee as SLClassObj, argCount, typeArgCount)
                }

                is SLBoundMethod -> {
                    if (callee.value.receiver !is SLClassInstanceObj && callee.value.receiver !is SLClassObj) {
                        runtimeError(INVALID_STATE,"Invalid receiver '${callee.value.receiver}' for method '${callee.value.method.function.name}'.")
                        return false
                    }
                    if (callee.value.receiver is SLClassInstanceObj) {
                        if (callee.value.method.function.modifier.contains(FunctionModifier.NATIVE)) {
                            val methodName =
                                "${callee.value.method.function.belongsTo}#${callee.value.method.function.name}"
                            if (!(globals.containsKey(methodName))) {
                                runtimeError(INVALID_STATE,"Native method '$methodName' not bound to anything.")
                                return false
                            }
                            if (globals[methodName] !is SLNativeFuncObj) {
                                runtimeError(INVALID_STATE,"Native method '$methodName' bound to invalid value '${globals[methodName]}'.")
                                return false
                            }
                            return callNative(globals[methodName] as SLNativeFuncObj, argCount, typeArgCount, callee.value.receiver)
                        }
                        val success = call(SLClosureObj(callee.value.method), argCount, typeArgCount, callee.value.receiver)
                        if (!success) return false
                        frameStack.peek().locals.add(0, callee.value.receiver)
                        return true
                    } else if (callee.value.receiver is SLClassObj) {
                        val modifier = callee.value.method.function.modifier
                        if (modifier.contains(FunctionModifier.STATIC) && modifier.contains(FunctionModifier.NATIVE)) {
                            val methodName = "${callee.value.method.function.belongsTo}#${callee.value.method.function.name}"
                            if (!(globals.containsKey(methodName))) {
                                runtimeError(INVALID_STATE,"Native method '$methodName' not bound to anything.")
                                return false
                            }
                            if (globals[methodName] !is SLNativeFuncObj) {
                                runtimeError(INVALID_STATE,"Native method '$methodName' bound to invalid value '${globals[methodName]}'.")
                                return false
                            }
                            return callNative(globals[methodName] as SLNativeFuncObj, argCount, typeArgCount, callee.value.receiver)
                        } else {
                            runtimeError(INVALID_OPERATION,"Can only call static methods on classes.")
                            return false
                        }
                    }
                }
            }
        }
        runtimeError(INVALID_OPERATION,"Can only call functions but tried to call '${Type.fromValue(callee.value)}'.")
        return false
    }

    fun callConstructor(callee: SLClassObj, argCount: Int, typeArgCount: Int): Boolean {
        // instantiation checks
        if (callee.value.isAbstract) {
            runtimeError(INVALID_OPERATION,"Can't instantiate abstract class '${callee.value.name}'.")
            return false
        }
        if (callee.value.isInterface) {
            runtimeError(INVALID_OPERATION,"Can't instantiate interface '${callee.value.name}'.")
            return false
        }
        if(callee.value.isLocked){
            if(callee.value.isEnum){
                runtimeError(INVALID_OPERATION,"Can't instantiate enum '${callee.value.name}'.")
                return false
            }
            runtimeError(INVALID_OPERATION,"Can't create more instances of class '${callee.value.name}' because it is locked.")
            return false
        }

        // create uninitialized instance
        val stack = frameStack.peek().stack
        val fields: MutableMap<String, SLField> =
            callee.value.fieldDefaults.mapValues { it.value.copy() }.toMutableMap()
        val instance =
            SLClassInstanceObj(SLClassInstance(callee.value, mutableMapOf(), fields))
        stack[stack.size - argCount - 1 - typeArgCount] = instance

        // reify type parameters
        val typeArgs = listOf(*Array(typeArgCount) { _ -> (frameStack.peek().peek() as SLType).value })
        typeArgs.forEachIndexed { i, it ->
            instance.value.typeParams[callee.value.typeParams.keys.toList()[i]] = it
        }
        fields.values.filter {
            if(it.type is Type.Parameter) {
                return@filter true
            } else if(it.type is Type.Union){
                if((it.type as Type.Union).types.any { innerIt -> innerIt is Type.Parameter }){
                    return@filter true
                }
            }
            return@filter false
        }.forEach { field ->
            if(field.type is Type.Parameter){
                val typeParamName = (field.type as Type.Parameter).param
                instance.value.typeParams[typeParamName]?.let { field.type = it }
            } else if(field.type is Type.Union){
                val types = (field.type as Type.Union).types
                val newTypes = mutableListOf<Type.Singular>()
                types.forEach {
                    if(it !is Type.Parameter) {
                        newTypes.add(it)
                    } else {
                        val typeParamName = it.param
                        val type = instance.value.typeParams[typeParamName]
                        if(type is Type.Singular){
                            newTypes.add(type)
                        } else if(type is Type.Union){
                            newTypes.addAll(type.types)
                        }
                    }
                }
                field.type = Type.Union(newTypes)
            }
        }

        // returns with true if there was no error and the call returned null
        // (class has only an implicit default no-args constructor),
        // otherwise returns with false
	    val constructor = findConstructor(callee.value, argCount, typeArgCount)
        if (constructor == null) {
            repeat(typeArgCount) {
                frameStack.peek().pop()
            }
            return !sunlite.hadRuntimeError
        }

        // call constructor
        val initMethod = callee.value.methods[constructor.name]!!
        val success = call(initMethod, argCount, typeArgCount)
        if (!success) return false
        frameStack.peek().locals.add(0, instance) // this
        return true
    }

    fun findConstructor(callee: SLClass, argCount: Int, typeArgCount: Int): SLFunction? {
        if (callee.methods.keys.any { it.contains("init") }) {
            val args = Array(argCount) { i -> Param(Type.fromValue(frameStack.peek().peek(typeArgCount+i).value)) }.reversedArray()
            val type = Type.ofFunction("", Type.NIL, args.toList())
            val constructor =
                callee.methods
                    .map { it.value.value.function }
                    .filter { it.name.contains("init") }
                    .filter { it.returnType == Type.NIL }
                    .filter { it.params.size == args.size }
                    .filter { it.params.zip(args).all { (p, a) -> Type.contains(a.type, p.type, this, this.sunlite) } }
            if(constructor.size > 1){
                runtimeError(INVALID_STATE,"Multiple identical constructors defined.")
                return null
            }

            if(constructor.isEmpty()){
                val availableConstructors =
                    callee.methods.keys
                        .filter { it.contains("init") }
                        .map{ it.replace("init","") }
                        .map{ Descriptor(it).getType() }.joinToString("\n\t")
                runtimeError(INVALID_ARGUMENTS,"Parameters do not match any defined constructor for class '${callee.name}'.\nGot ${type}, expected one of\n\t${availableConstructors}\n")
                return null
            }

            return constructor.first()

        } else if (argCount != 0) {
            runtimeError(INVALID_ARGUMENTS,"Expected 0 arguments but got $argCount.")
            return null
        }
        return null
    }

    fun callNative(callee: SLNativeFuncObj, argCount: Int, typeArgCount: Int = 0, receiverObj: AnySLValue? = null): Boolean {
        if (!callee.value.varargs && argCount != callee.value.arity.size) {
            runtimeError(INVALID_ARGUMENTS,"Expected ${callee.value.arity.size} arguments but got ${argCount}.")
            return false
        }

        if (callee.value.typeArity != -1 && typeArgCount != callee.value.typeArity) {
            runtimeError(INVALID_ARGUMENTS,"Expected ${callee.value.typeArity} type arguments but got ${typeArgCount}.")
            return false
        }

        frameStack.peek().stack.removeAt((frameStack.peek().stack.size - 1) - argCount - typeArgCount)
        val typeArgs: Array<SLType> = Array(typeArgCount) { _ -> (frameStack.peek().pop() as SLType) }
        val args: Array<AnySLValue> = Array(argCount) { i ->
            val value = frameStack.peek().pop()
            if (!callee.value.varargs && !typeChecker.checkType(callee.value.arity[(argCount-i)-1], Type.fromValue(value.value), true)) {
                return false
            }
            value
        }
	    typeArgs.reverse()
        args.reverse()
        val value = callee.value.call(this, args, typeArgs, receiverObj)
        frameStack.peek().push(value)
        return true
    }

    fun call(callee: SLClosureObj, argCount: Int, typeArgCount: Int = 0, receiverObj: AnySLValue? = null, internal: Boolean = false): Boolean {
        val receiver = (receiverObj as SLClassInstanceObj?)?.value
        if (callee.value.function.modifier.contains(FunctionModifier.ABSTRACT)) {
            runtimeError(INVALID_OPERATION,"Can't call abstract method '${callee.value.function.name}'.")
            return false
        }

        if (argCount != callee.value.function.arity && !internal) {
            runtimeError(INVALID_ARGUMENTS,"Expected ${callee.value.function.arity} arguments but got ${argCount}.")
            return false
        }

        if (frameStack.size == MAX_FRAMES) {
            runtimeError(STACK_OVERFLOW,"Stack overflow.")
            return false
        }

        if(callee.value.function.annotations.contains("TailRec")){
            val fr = frameStack.peek()
	        if (fr.closure == callee.value) {
                if(Opcodes.entries[fr.closure.function.chunk.code[fr.pc].toInt()] == Opcodes.RETURN){
                    fr.pc = 0
                    fr.stack.removeAt(0)
                    for (i in 0 until argCount) {
                        fr.locals[i] = fr.stack[i]
                    }
                    fr.stack.clear()
                    return true
                }
	        }
        }

        val locals = mutableListOf<AnySLValue>()
        locals.addAll(Array(callee.value.function.localsCount - argCount) { i -> SLUninitialized })
        for (i in 0 until argCount) {
            locals.add(frameStack.peek().peek(typeArgCount + i))
        }
        var functionTypeArgs = mutableListOf<SLType>()
        for (i in 0 until typeArgCount) {
            functionTypeArgs.add(frameStack.peek().pop() as SLType)
        }
        var frameFunction = callee.value
        /*if(receiver != null){
            if(functionTypeArgs.size >= receiver.typeParams.size){
                functionTypeArgs = functionTypeArgs.subList(receiver.typeParams.size, functionTypeArgs.size)
                val list = callee.value.function.typeParams.mapIndexed { index, param ->
                    Param(
                        param.token,
                        functionTypeArgs[index].value
                    )
                }.toList()
                val fullyReified = reifyFunction(callee.value.function, list)
                frameFunction = SLClosure(fullyReified, callee.value.upvalues)

	            frameStack.peek().stack[frameStack.peek().stack.size - argCount - 1] =
		            SLBoundMethodObj(SLBoundMethod(frameFunction, receiverObj))
            }
        }*/
        //locals.addAll(Array(argCount) { i -> frameStack.peek().peek(i - typeArgCount) })
        locals.reverse()
        if (callee.value.function.modifier.contains(FunctionModifier.STATIC)) locals.add(0, SLNil)
        val frame = CallFrame(frameFunction, locals)
        frameStack.push(frame)
        return true
    }

    fun findClass(path: String): SLClassObj? {
        if(sunlite.debug){
            sunlite.printDebug("Finding class: '$path'.")
        }
        if(globals[path] != null){
            return globals[path] as SLClassObj
        }
        if(classLoader != null){
            val method = classLoader!!.clazz.methods["findClass"]!!
            val clazz = internalCall(method, listOf(SLClassInstanceObj(classLoader!!), SLString(name)))
            if (clazz is SLClassObj) return clazz
        }
        val paths = path.split("::").toMutableList()
        //if(paths.size <= 1) {
        //    if(moduleLoader != null){
        //        //todo:
        //        return noClassFound(path)
        //    } else noClassFound(path)
        //}
        val first = paths.removeFirst()
        if(paths.isNotEmpty()) paths.removeLast()
        var current: SLModule? = findModule(first)?.value ?: return noClassFound(path)
        paths.forEach {
            current = (current!!.findModule(this,it) as? SLModuleObj)?.value ?: return noClassFound(path)
        }
        current?.loadModule(this)
        current?.runModule(this)
        val clazz = globals[path] as? SLClassObj ?: return noClassFound(path)
        if(sunlite.debug){
            sunlite.printDebug("Found class: '$path' -> ${clazz}.")
        }
        return clazz
    }

    private fun noClassFound(path: String): Nothing? {
        if(path.contains("sunlite::stdlib")) {
            throw VMError("Could not find class '$path'!")
        }
        runtimeError(NO_CLASS,"Could not find class '$path'!")
        return null
    }

    fun findModule(name: String): SLModuleObj? {
        if(sunlite.debug){
            sunlite.printDebug("Finding module: '$name'.")
        }
        if(globals.containsKey(name)) {
            return globals[name] as? SLModuleObj
        }
        /*sunlite.autoImported[name]?.let {
            moduleCache[name]?.let {
                if(debug){
                    sunlite.printInfo("Loading module from cache: '$name'.")
                }
                call(SLClosureObj(SLClosure(it)),0)
                currentFrame = frameStack.peek()
                return true
            }
        }*/
        /*
        imports[name]?.let {
            try {
                val chunk = loadModule(name, it) ?: return false
                call(chunk,0)
                currentFrame = frameStack.peek()
                return true
            } catch (e: VMError){
                throw VMError("Could not find module '$name'", e)
            }
        }*/
        return getModule(name)
    }

    fun getModule(name: String): SLModuleObj? {
        //if(moduleLoader != null){
        //    //todo:
        //    return null
        //} else {
            val module = getModuleNative(name) ?: return null
            globals[module.name] = SLModuleObj(module)
            return SLModuleObj(module)
        //}
    }

    fun getModuleNative(name: String): SLModule? {
        var url = Sunlite::class.java.getResource("/$name")
        if(compiled) url = null //todo: replace later
        var path: Path? = null
        val invalidPaths: MutableList<String> = mutableListOf()
        if(url == null){
            sunlite.path.forEach { p ->
                try {
                    if(p.endsWith(name)){
                        if(sunlite.pathExistsFunction.apply(Path(p))){
                            path = Path(p)
                            return@forEach
                        }
                    }
                    /*Path(p,name).let {
                        if(sunlite.pathExistsFunction.apply(it)){
                            path = it
                            return@forEach
                        }
                    }*/
                    return@forEach
                } catch (_: IOException) {
                    invalidPaths.add(p)
                }
            }
        } else {
            url.path.substring(1).let { p ->
                if(p.isNotEmpty()){
                    Path(p).let {
                        if(sunlite.pathExistsFunction.apply(it)){
                            path = it
                        }
                    }
                }
            }
        }
        if(path == null){
            if(name == "sunlite"){
                throw VMError("Could not find module '$name'!")
            }
            runtimeError(NO_MODULE,"Could not find module '$name'!")
            return null
        }
        val contents = if(sunlite.isDirFunction.apply(path)) sunlite.dirListFunction.apply(path) else listOf()
        return SLModule(name, path, sunlite.isDirFunction.apply(path), contents.toMutableList())
    }

    /*fun loadModule(name: String, path: String): SLClosureObj? {
        if(moduleLoader != null){
            if(debug){
                sunlite.printInfo("Loading module '$name' with path '$path/$name' using '${moduleLoader!!.clazz.name}'.")
            }
            val loadMethod = moduleLoader!!.clazz.methods["load"]!!
            val args: MutableList<AnySLValue> = mutableListOf()
            args.add(SLClassInstanceObj(moduleLoader!!))
            args.add(SLString(name))
            args.add(SLString(path))
            val result = internalCall(loadMethod, args)
            if(result !is SLClosureObj) return null
            if(debug){
                sunlite.printInfo("Loaded module '$name' with path '$path/$name' using '${moduleLoader!!.clazz.name}' as '${result}'.")
            }
            return result
        } else {
            return loadModuleNative(name, path)
        }
    }

    fun loadModuleNative(name: String, file: String): SLClosureObj {
        if(debug){
            sunlite.printInfo("Loading module '$name' from file '$file/$name.slc'.")
        }
        var stream: InputStream?
        val invalidPaths: MutableList<String> = mutableListOf()

        stream = Sunlite::class.java.getResourceAsStream("/$file/$name.slc")

        if(stream == null){
            sunlite.path.forEach {
                try {
                    stream = sunlite.readStreamFunction.apply("$it/$file/$name.slc")
                    return@forEach
                } catch (_: IOException) {
                    invalidPaths.add(it)
                }
            }
        }

        if(stream == null){
            throw VMError("Could not find '$file::$name'.")
        }

        DataInputStream(stream.buffered()).use { s ->
            val program: SLFunction = SLFunction.read(s)
            //moduleCache[name] = program
            program.chunk.debugInfo.classData.forEach { (string, data) ->
                classes[string] = data
            }
            return SLClosureObj(SLClosure(program))
        }
    }*/

    /*fun loadString(code: String, path: String = "<loaded chunk>"): SLClosureObj? {
        //if (sunlite.collector == null) return null //sunlite.collector = TypeCollector(sunlite, this)
        val scanner = Scanner(code, sunlite)
        val tokens = scanner.scanTokens(path)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }
        var parser = Parser(tokens, sunlite, true)
        var statements = parser.parse(path)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }

        //sunlite.collector!!.collect(statements, path, sunlite.compileStep)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }

        parser = Parser(tokens, sunlite)
        statements = parser.parse(path)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }

        val checker = TypeChecker(sunlite, this)
        checker.check(statements)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }

        val compiler = Compiler(sunlite, this, null)
        val program =
            compiler.compile(FunctionType.CHUNK, arrayOf(FunctionModifier.CHUNK), Type.NIL, listOf(), listOf(), statements, path)
        if (sunlite.hadError) {
            sunlite.hadError = false
            return null
        }

        val closure = SLClosure(program)
        return SLClosureObj(closure)
    }*/

    private fun isFalse(value: AnySLValue): Boolean {
        return value is SLNil || value is SLBool && !value.value
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN", "RemoveRedundantQualifierName")
    inline fun <reified V> isType(value: AnySLValue,): V? {
	    if(typeChecker.checkType(Type.fromClass(V::class.java), Type.fromValue(value.value), true)) {
            if(value.value is Number){
                when(V::class.java){
                    java.lang.Byte::class.java -> return value.value.toByte() as V
                    java.lang.Short::class.java -> return value.value.toShort() as V
                    java.lang.Integer::class.java -> return value.value.toInt() as V
                    java.lang.Long::class.java -> return value.value.toLong() as V
                    java.lang.Float::class.java -> return value.value.toFloat() as V
                    java.lang.Double::class.java -> return value.value.toDouble() as V
                }
            }
		    return value.value as V
	    } else return null
    }

    private fun readByte(frame: CallFrame): Int {
        return frame.closure.function.chunk.code[frame.pc++].toInt()
    }

    private fun readShort(frame: CallFrame): Int {
        frame.pc += 2
        val upperByte = frame.closure.function.chunk.code[frame.pc - 2]
        val lowerByte = frame.closure.function.chunk.code[frame.pc - 1]
        return ((upperByte.toInt() and 0xFF) shl 8 or (lowerByte.toInt() and 0xFF))
    }

    fun internalCall(func: SLClosureObj, args: List<AnySLValue>? = null): AnySLValue {
        try {
            val subVM = VM(sunlite, arrayOf())
            subVM.internal = true
            subVM.compiled = compiled
            subVM.depth = depth + 1
            //subVM.imports.putAll(imports)
            //subVM.moduleCache.putAll(moduleCache)
            subVM.classes.putAll(classes)
            subVM.globals.putAll(globals)
            subVM.classLoader = classLoader
            subVM.call(func, 0, internal = true)
            subVM.currentFrame = subVM.frameStack.peek()
            if(args != null){
                subVM.currentFrame?.locals?.let {
                    it.clear()
                    it.addAll(args)
                }
            }
            subVM.state = ThreadState.INITIALIZED
            val result = subVM.run()
            classes.putAll(subVM.classes)
            globals.putAll(subVM.globals)
            //imports.putAll(subVM.imports)
            instCounter += subVM.instCounter
            return result
        } catch (e: VMError){
            throw VMError("Internal method call failed.",e);
        }
    }

    fun internalLoadClass(name: String): SLClassObj {
        try {
            val subVM = VM(sunlite, arrayOf())
            subVM.noExceptions = true
            subVM.internal = true
            subVM.compiled = compiled
            subVM.depth = depth + 1
            //subVM.imports.putAll(imports)
            //subVM.moduleCache.putAll(moduleCache)
            subVM.classes.putAll(classes)
            subVM.globals.putAll(globals)
            subVM.classLoader = classLoader
	        if (subVM.findClass(name) != null) {
                subVM.state = ThreadState.INITIALIZED
                subVM.run()
	        } else {
                throw VMError("Class '$name' not found.")
            }
            instCounter += subVM.instCounter
            return subVM.globals[name] as SLClassObj
        } catch (e: VMError){
            throw VMError("Internal class loading of '$name' failed.",e);
        }

    }

    fun makeExceptionObject(message: String): SLClassInstanceObj {
        val clazz: SLClassObj
        try {
            clazz = findClass("sunlite::stdlib::exception::Exception")!!
        } catch (e: VMError){
            printStacktrace(message)
            throw VMError("Failed to create exception object.", e)
        } catch (e: NullPointerException){
            printStacktrace(message)
            throw VMError("Failed to create exception object.", e)
        }

        val fields: MutableMap<String, SLField> =
            clazz.value.fieldDefaults.mapValues { it.value.copy() }.toMutableMap()
        fields["message"]?.value = SLString(message)
        val trace = getCurrentStacktrace(false)

        fields["stacktrace"]?.value = SLArrayObj(SLArray(trace.size, this, Type.STRING).overwrite(trace as Array<AnySLValue>))
        return SLClassInstanceObj(SLClassInstance(clazz.value, mutableMapOf(), fields))
    }

    fun getCurrentStacktrace(removeFirst: Boolean): Array<SLString> {
        val trace = mutableListOf<String>().apply {
            for ((index, frame) in frameStack.withIndex()) {
                if(index == frameStack.size-1 && removeFirst) continue
                try {
                    add(frame.toString())
                } catch (e: Exception) {
                    add("<error>")
                }
            }
        }.map { SLString(it) }.toTypedArray()
        return trace
    }

    fun throwException(message: String) {
        throwException(frameStack.size - 1, makeExceptionObject(message))
    }

    fun throwException(index: Int, e: SLClassInstanceObj) {
        if (index < 0) {
            throw UnhandledException(e)
        }
        //if(sunlite.debug){
        //    sunlite.printDebug("Exception with depth $index thrown at ${frameStack.getOrNull(index)}!")
        //    val message = e.value.fields["message"]?.value.toString()
        //    sunlite.printDebug("Exception message: $message")
        //    if(sunlite.stacktrace){
        //        sunlite.printDebug(getStacktrace("Stacktrace:"))
        //    }
        //}
        val fr = frameStack[index]
        var closest = Integer.MAX_VALUE
        var exceptionHandler: Map.Entry<IntRange, IntRange>? = null
        fr.closure.function.chunk.exceptions.forEach {
            if (it.key.contains(fr.pc)) {
                val distance = it.value.start - fr.pc
                if (closest > distance) {
                    exceptionHandler = it
                    closest = distance
                }
            }
        }
        if (exceptionHandler != null) {
            val stack: Stack<CallFrame> = Stack()
            frameStack.forEachIndexed { i, callFrame ->
                if (i <= index) stack.push(callFrame)
            }
            frameStack.clear()
            stack.forEach { frameStack.push(it) }
            if (fr != frameStack.peek()) {
                throw VMError("Frames were unwinded incorrectly! $fr != ${frameStack.peek()}")
            }
            //fr.stack.clear()
            fr.stack.push(e)
            fr.pc = exceptionHandler.value.start
            if (currentException != null) currentException = null
            if(sunlite.debug) {
                sunlite.printDebug("Exception with depth $index caught at ${frameStack.getOrNull(index)}. Resuming execution at PC: ${fr.pc}")
                val message = e.value.fields["message"]?.value.toString()
                sunlite.printDebug("Exception message: $message")
                if(sunlite.stacktrace){
                    sunlite.printDebug(getStacktrace("Stacktrace:"))
                }
            }
        } else {
            if (currentException == null) {
                exceptionStacktrace.clear()
                exceptionStacktrace.addAll(frameStack)
            }
            currentException = e
            throwException(index - 1, e)
        }
    }

    fun getStacktrace(e: SLClassInstanceObj): String {
        val message = e.value.fields["message"]?.value.toString()
        val trace = (e.value.fields["stacktrace"]?.value?.value as SLArray?)?.internal()
        val cause = e.value.fields["cause"]?.value
        val sb = StringBuilder()
        sb.append("Thread '${name}': ")/*.append(e.value.clazz.name).append(": ")*/.append(message).append("\n")
        trace?.forEach {
            sb
                .append("\tat ")
                .append(it.value)
                .append("\n")
        }
        if(cause is SLClassInstanceObj){
	        cause.let {
		        sb.append("Caused by: ")
		        sb.append(getStacktrace(it))
	        }
        }

        return sb.toString()
    }

    fun getStacktrace(s: String): String {
        val fr = frameStack.lastOrNull()
        val sb = StringBuilder()
        sb.append("Thread '${name}': ").append(s).append("\n")
        for (frame in (frameStack.clone() as Stack<*>)) {
            try {
                sb.append("\tat ")
                sb.append(frame)
                sb.append("\n")
            } catch (e: Exception) {
                sb.append("\n<frame unavailable>")
            }
        }

        if (sunlite.debug) {
            sb.append("\n")
            try {
                if (fr != null) {
                    sb.append("stack @ ${fr.closure.function.chunk.debugInfo.file}::${fr.closure.function.chunk.debugInfo.name}: ")
                    for (value in fr.stack) {
                        sb.append("[ ")
                        sb.append(value.toString().subSequence(0, value.toString().length.coerceAtMost(100)))
                        sb.append(" ]")
                    }
                    sb.append("\n")
                    sb.append("-> ")
                    val offset = Disassembler.disassembleInstruction(sb, fr.closure.function.chunk, fr.pc)
                } else {
                    sb.append("<empty stack>")
                    sb.append("\n")
                }

                if (fr != null) {
                    sb.append("locals @ ${fr.closure.function.chunk.debugInfo.file}::${fr.closure.function.chunk.debugInfo.name}: ")
                    for (value in fr.locals) {
                        sb.append("[ ")
                        sb.append(value.toString().subSequence(0, value.toString().length.coerceAtMost(100)))
                        sb.append(" ]")
                    }
                    if (fr.locals.isEmpty()) {
                        sb.append("[ ]")
                    }
                    sb.append("\n")
                }
            } catch (e: Exception){
                sb.append("\n<error in disassembly>")
            }
        }
        return sb.toString()
    }

    fun printStacktrace(s: String) {
        sunlite.printErr(getStacktrace(s))
    }

    fun printStacktrace(e: SLClassInstanceObj) {
        sunlite.printErr(getStacktrace(e))
    }

    fun runtimeError(kind: VMExceptions, message: String?) {
        /*if (stacktrace) {
            Exception("runtime error: $message").printStackTrace()
        }*/

        if(noExceptions){
            throw VMError("InternalError: ${message.toString()}")
        }

        if(sunlite.debug){
            sunlite.printErr("Runtime error: $kind: ${message.toString()}")
            if(sunlite.stacktrace){
                sunlite.printErr(getStacktrace("Stacktrace:"))
                Exception("Stacktrace: ").printStackTrace()
            }
        }

        sunlite.hadRuntimeError = true

        throwException(kind.name.lowercase().split("_").joinToString("") { it.capitalize() }+": "+message.toString())
    }

    fun terminate(){
        state = ThreadState.TERMINATED
        debugger?.close()
    }

    fun compile(
        src: String,
        paths: List<String>
    ): ByteArray {
        val sunlite = Sunlite(sunlite)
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
                })) ?: throw CompilationException(errs)//return SLArrayObj.of(this, STRING, *errs.toTypedArray())
            return bytes.toByteArray()
        } catch (e: Exception) {
            if (sunlite.stacktrace) {
                e.printStackTrace()
            }
            throw CompilationException(errs)
            //return SLArrayObj.of(this, STRING, e.message ?: "Compilation failed.")
        }
    }

    fun load(
        bytes: ByteArray
    ): SLClosureObj? {
        try {
            bytes.inputStream().use { s ->
                val program: SLFunction = SLFunction.read(DataInputStream(s), this)
                program.chunk.debugInfo.classData.forEach { (string, data) ->
                    classes[string] = data
                }
                return SLClosureObj(SLClosure(program))
            }
        } catch (e: Exception) {
            return null
        }
    }
}