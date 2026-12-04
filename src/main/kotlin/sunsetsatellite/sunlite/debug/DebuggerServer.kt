package sunsetsatellite.sunlite.debug

import org.apache.commons.io.IOUtils.writer
import sunsetsatellite.sunlite.lang.BreakpointListener
import sunsetsatellite.sunlite.lang.LogEntryReceiver
import sunsetsatellite.sunlite.lang.Type
import sunsetsatellite.sunlite.vm.CompilationException
import sunsetsatellite.sunlite.vm.Disassembler
import sunsetsatellite.sunlite.vm.UnhandledException
import sunsetsatellite.sunlite.vm.VM
import sunsetsatellite.sunlite.vm.VMError
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.ServerSocket
import java.net.Socket

class DebuggerServer(val vm: VM, val port: Int = 24128): Thread(), BreakpointListener, LogEntryReceiver {
    private val socket: ServerSocket = ServerSocket(port)
    val clients: MutableList<ClientHandler> = mutableListOf()

    val commands: MutableMap<String, (Socket, PrintWriter, List<String>) -> Unit> = mutableMapOf()
    val logLevel: MutableList<String> = mutableListOf("off")

    init {
        commands["help"] = { client, writer, args ->
            writer.println("Available commands:")
            writer.println("stacktrace - show the current stacktrace")
            writer.println("breakpoint <file> <line> - (un)set a breakpoint")
            writer.println("breakpoints - show all breakpoints")
            writer.println("continue - continue execution")
            writer.println("bytecode <index> - show the bytecode of the frame method at the given index")
            writer.println("frame <index> - show info about stack frame at the given index")
            writer.println("log <levels...=off,all,debug,info,warn,err> - set the log level")
            writer.println("eval <code> - evaluate the given expression")
            writer.println("stats - show current VM state")
            writer.println("help - show this message")
            writer.println("reconnect <ip> <port> - reconnect to a debugger at ip:port")
            writer.println("exit - exit the debugger")
        }
        commands["stacktrace"] = { clientSocket, writer, args ->
            val stacktrace = vm.getStacktrace("Stacktrace: ")
            writer.println(stacktrace)
        }
        commands["breakpoint"] = { clientSocket, writer, args ->
            if(args.size != 2) {
                writer.println("Expected 2 arguments for breakpoint command, got only ${args.size}.")
            } else {
                val file = args[0]
                val line = args[1].toInt()
                if(vm.sunlite.breakpoints[file]?.contains(line) == true){
                    vm.sunlite.breakpoints[file]?.remove(line)
                    writer.println("Breakpoint removed from line $line in $file.")
                } else {
                    vm.sunlite.breakpoints.computeIfAbsent(file) {mutableListOf()}.add(line)
                    writer.println("Breakpoint added to line $line in $file.")
                }
            }
        }
        commands["breakpoints"] = { clientSocket, writer, args ->
            writer.println("Breakpoints:")
            vm.sunlite.breakpoints.forEach { (file, line) ->
                writer.println("- $file: [${line.joinToString(", ")}]")
            }
        }
        commands["continue"] = { clientSocket, writer, args ->
            vm.continueExecution = true
            writer.println("Execution resumed.")
        }
        commands["bytecode"] = { clientSocket, writer, args ->
            if(args.isEmpty()){
                writer.println(Disassembler.disassembleChunk(vm.frameStack.peek().closure.function.chunk))
            } else {
                val index = args[0].toInt()
                val frame = vm.frameStack.getOrNull(index)
                if(frame != null){
                    writer.println(Disassembler.disassembleChunk(frame.closure.function.chunk))
                } else {
                    writer.println("Invalid frame index.")
                }
            }
        }
        commands["frame"] = { clientSocket, writer, args ->
            if(args.isEmpty()){
                writer.println("Expected 1 argument for frame command, got only 0.")
            } else {
                val index = args[0].toInt()
                val frame = vm.frameStack.getOrNull(index)
                if(frame != null){
                    writer.println(frame.toString())
                    writer.println("PC: ${frame.pc}")
                    writer.println("Stack:")
                    frame.stack.forEach{ writer.println("- $it: ${Type.fromValue(it.value)}") }
                    writer.println("Locals:")
                    frame.locals.forEachIndexed { index, it ->
                        val info = frame.closure.function.chunk.debugInfo
                        writer.println("- ${info.locals.getOrNull(index) ?: "<local $index>"}: ${Type.fromValue(it.value)} = $it")
                    }
                } else {
                    writer.println("Invalid frame index.")
                }
            }
        }
        commands["stats"] = { clientSocket, writer, args ->
            writer.println("Name: ${vm.name}")
            writer.println("State: ${vm.state} ${if(vm.state == VM.ThreadState.SUSPENDED) "(${vm.yieldValue})" else ""}")
            writer.println("Instructions executed: ${vm.instCounter}")
        }
        commands["log"] = { clientSocket, writer, args ->
            logLevel.clear()
            logLevel.add("off")
            args.forEach {
                if(it != "all" && it != "off" && it != "debug" && it != "info" && it != "warn" && it != "err"){
                    writer.println("Invalid log level: $it")
                } else {
                    logLevel.add(it)
                }
            }
            writer.println("Set log levels to: $logLevel")
        }
        commands["eval"] = { clientSocket, writer, args ->
            val code = args.joinToString(" ")
            try {
                val bytes = vm.compile("return $code;", vm.sunlite.path)
                val f = vm.load(bytes) ?: throw CompilationException("Failed to load evaluation expression.")
                val value = vm.internalCall(f)
                writer.println("Evaluation result: $value")
            } catch (e: CompilationException) {
                writer.println("Compilation failed:\n${e.errs.joinToString("\n")}")
            } catch (e: VMError){
                writer.println("VM error: ${e.message}")
                if(e.cause != null){
                    var c: Throwable? = e.cause
                    while(c?.cause != null){
                        writer.println("caused by: ${c.cause!!.message}")
                        c = c.cause
                    }
                }
            } catch (e: UnhandledException){
                writer.println("Evaluation threw: ${e.message}")
            }
        }
        vm.sunlite.breakpointListeners.add(this)
    }

    inner class ClientHandler(val clientSocket: Socket): Thread() {
        lateinit var reader: BufferedReader
        lateinit var writer: PrintWriter

        override fun run(){
            reader = BufferedReader(InputStreamReader(clientSocket.getInputStream()))
            writer = PrintWriter(clientSocket.getOutputStream(), true)
            while(true){
                if(vm.state == VM.ThreadState.TERMINATED) break
                val input = reader.readLine()
                vm.sunlite.printDebug("Received debug command: $input")
                if(input == null) continue
                val parts = input.split(" ")
                try {
                    parts.firstOrNull()?.let { command ->
                        commands[command]?.invoke(clientSocket, writer, parts.subList(1, parts.size))
                    } ?: writer.println("Invalid command '$input'!")
                } catch (e: Exception) {
                    writer.println("Error executing command '$input'.")
                    e.printStackTrace()
                }
            }
            close()
        }

        fun close() {
            writer.println("Debugger server closed.")
            reader.close()
            writer.close()
            clientSocket.close()
        }

    }

    override fun run() {
        vm.sunlite.printDebug("Debugger server started on port $port.")
        while (true){
            if(vm.state == VM.ThreadState.TERMINATED) break
            val clientSocket = socket.accept()
            val clientHandler = ClientHandler(clientSocket)
            clients.add(clientHandler)
            clientHandler.start()
        }
        close()
    }

    fun close(){
        socket.close()
        clients.forEach {
            it.writer.println("Connection terminated.")
            it.close();
        }
    }

    override fun breakpointHit(line: Int, file: String?, vm: VM) {
        if(socket.isClosed) return
        clients.forEach {
            if(!it.clientSocket.isClosed) {
                it.writer.println("Breakpoint hit on line $line at $file!")
            }
        }
    }

    override fun debug(message: String) {
        if(socket.isClosed) return
        if(logLevel.contains("debug") || logLevel.contains("all")) {
            clients.forEach {
                if(!it.clientSocket.isClosed) {
                    it.writer.println("[DEBUG] $message")
                }
            }
        }
    }

    override fun info(message: String) {
        if(socket.isClosed) return
        if(logLevel.contains("info") || logLevel.contains("all")) {
            clients.forEach {
                if(!it.clientSocket.isClosed) {
                    it.writer.println("[INFO] $message")
                }
            }
        }
    }

    override fun warn(message: String) {
        if(socket.isClosed) return
        if(logLevel.contains("warn") || logLevel.contains("all")) {
            clients.forEach {
                if(!it.clientSocket.isClosed) {
                    it.writer.println("[WARN] $message")
                }
            }
        }
    }

    override fun err(message: String) {
        if(socket.isClosed) return
        if(logLevel.contains("err") || logLevel.contains("all")) {
            clients.forEach {
                if(!it.clientSocket.isClosed) {
                    it.writer.println("[ERROR] $message")
                }
            }
        }
    }
}