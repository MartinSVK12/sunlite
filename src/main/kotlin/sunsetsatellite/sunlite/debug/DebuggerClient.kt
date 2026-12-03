package sunsetsatellite.sunlite.debug

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.Socket
import java.util.Scanner
import kotlin.system.exitProcess


class DebuggerClient {

    var reader: BufferedReader
    var writer: PrintWriter
    var socket: Socket
    var receiver: Receiver? = null

    constructor(ip: String = "localhost", port: Int = 24128) {
        socket = Socket(ip, port)
        writer = PrintWriter(socket.getOutputStream(), true)
        reader = BufferedReader(InputStreamReader(socket.getInputStream()))
        receiver = Receiver()
        receiver?.start()
    }

    companion object {
        @JvmStatic
        fun main(args: Array<String>) {
            if(args.size > 2){
                println("Usage: sldb (ip=localhost) (port=24128)")
                return
            }
            if(args.isEmpty()){
                DebuggerClient().run()
            } else if(args.size == 1){
                DebuggerClient(port = args[0].toInt()).run()
            } else {
                DebuggerClient(args[0], args[1].toInt()).run()
            }
        }
    }

    inner class Receiver : Thread() {
        override fun run() {
            while(true){
	            val response = reader.readLine() ?: break
	            println(response)
            }
        }
    }

    fun run(){
        if(socket.isConnected) {
            println("Connected to debugger at ${socket.inetAddress.hostAddress}:${socket.port}.")
        }
        while(true){
            val sc = Scanner(System.`in`)
            val input = sc.nextLine()
            println("> $input")

            if(input == "exit") {
                stop()
                receiver?.stop()
                exitProcess(0)
            }
            if(input.startsWith("reconnect")){
                val split = input.split(" ").toMutableList()
                if(split.isNotEmpty()) split.removeFirst()
                if(split.size != 2) {
                    writer.println("Expected 2 arguments for reconnect command, got only ${split.size}.")
                    continue
                }
                stop()
                receiver?.stop()
                val ip = split[1]
                val port = split[2].toInt()
                socket = Socket(ip, port)
                writer = PrintWriter(socket.getOutputStream(), true)
                reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                if(socket.isConnected) {
                    println("Connected to debugger at ${socket.inetAddress.hostAddress}:${socket.port}.")
                }
                receiver = Receiver()
                receiver?.start()
                continue
            }
            if(socket.isClosed || !socket.isConnected || receiver?.isAlive == false){
                println("No connection. Use 'reconnect <ip> <port>'.")
                continue
            }
            writer.println(input)
        }
    }

    fun stop() {
        reader.close()
        writer.close()
        socket.close()
    }

}