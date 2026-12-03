package sunsetsatellite.sunlite.vm

import sunsetsatellite.sunlite.lang.Sunlite
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.nameWithoutExtension

class SLModule(
    val name: String,
    val path: Path,
    var empty: Boolean,
    val contents: MutableList<Path> = mutableListOf(),
    val env: MutableMap<String, AnySLValue> = mutableMapOf(),
    var initializer: SLClosureObj? = null,
    var loader: SLClassInstance? = null
) {
    var initialized = false

    fun findModule(vm: VM, name: String): AnySLValue? {
        if(vm.sunlite.debug){
            vm.sunlite.printDebug("Finding module: '$name' in '${this.name}'.")
        }
        loadModule(vm)
        runModule(vm)
        if(env.containsKey(name)){
            return env[name]
        }
        contents.find { it.fileName.nameWithoutExtension == name }?.let {
            val module = getModule(vm, it) ?: return null
            env[name] = module
            return module
        }
        if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
            throw VMError("Could not find module '$name'!")
        }
        vm.runtimeError(VMExceptions.NO_MODULE,"Could not find module '$name'!")
        return null
    }

    fun runModule(vm: VM) {
        if(!initialized && !empty && initializer != null){
            initialized = true
	        if(vm.sunlite.debug) {
		        vm.sunlite.printDebug("Activating module: '${this.name}'.")
	        }
            vm.internalCall(initializer!!)
        } else if(!initialized) {
            initialized = true
        }
    }

    fun getModule(vm: VM, path: Path): SLModuleObj? {
        //if(loader != null){
        //    //todo:
        //    return null
        //} else {
            val fullPath = this.path.resolve(path)
            if(!vm.sunlite.pathExistsFunction.apply(fullPath)) {
                if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
                    throw VMError("Could not load module '$name'!")
                }
                vm.runtimeError(VMExceptions.NO_MODULE,"Could not load module '$name'!")
                return null
            }
            val module = getModuleNative(vm, path) ?: return null
            return SLModuleObj(module)
        //}
    }

    fun loadModule(vm: VM) {
		if(vm.sunlite.debug){
			vm.sunlite.printDebug("Loading module: '${this.name}'.")
		}
        if(initializer == null && !empty){
            //if(loader != null){
            //    val method = loader!!.clazz.methods["loadModule"]!!
            //    val v = vm.internalCall(method, listOf(SLClassInstanceObj(loader!!), SLString(name), SLString(path.toString())))
            //    when (v) {
            //        is SLClosureObj -> {
            //            initializer = v
            //        }
            //
            //        else -> {
            //            loadModuleNative(vm)
            //        }
            //    }
            //} else {
                loadModuleNative(vm)
            //}
        }
    }

    fun loadModuleNative(vm: VM){
        if(!vm.sunlite.pathExistsFunction.apply(path)){
            if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
                throw VMError("Could not load module '$name'!")
            }
            vm.runtimeError(VMExceptions.NO_MODULE,"Could not load module '$name'!")
            return
        }
        try {
            val stream: InputStream? = vm.sunlite.readStreamFunction.apply(Path(this.path.toString(), "$name.slc").toString())
            if(stream == null){
                if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
                    throw VMError("Could not load module '$name'!")
                }
                vm.runtimeError(VMExceptions.NO_MODULE,"Could not load module '$name'!")
                return
            }
            DataInputStream(stream.buffered()).use { s ->
                val program: SLFunction = SLFunction.read(s, vm)
                //vm.moduleCache[name] = program
                program.chunk.debugInfo.classData.forEach { (string, data) ->
                    vm.classes[string] = data
                }
                initializer = SLClosureObj(SLClosure(program))
            }
        } catch (e: Exception){
            if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
                throw VMError("Could not load module '$name': ${e.message}")
            }
            //throw VMError("Could not load module '$name'", e)
            vm.runtimeError(VMExceptions.NO_MODULE,"Could not load module '$name': ${e.message}")
            return
        }
        if(initializer == null){
            if(name == "sunlite" || (path.toString().contains("sunlite") && path.toString().contains("stdlib"))){
                throw VMError("Could not load module '$name'!")
            }
            vm.runtimeError(VMExceptions.NO_MODULE,"Could not load module '$name'!")
            return
        }
        //vm.call(initializer!!,0)
        //vm.currentFrame = vm.frameStack.peek()
    }

    fun getModuleNative(vm: VM, name: Path): SLModule? {
        val modulePath = this.path.resolve(name)
        var url = Sunlite::class.java.getResource(modulePath.toString().replace("\\","/"))
        if(url == null){
            try {
                url = modulePath.toUri().toURL()
            } catch (e: Exception){ }
        }
        if(vm.compiled) url = null
        var path: Path? = null
        val invalidPaths: MutableList<String> = mutableListOf()
        if(url == null){
            vm.sunlite.path.forEach { p ->
                try {
                    if (modulePath.startsWith(p)) {
                        if(vm.sunlite.pathExistsFunction.apply(modulePath)){
                            path = modulePath
                            return@forEach
                        }
                    }
                    /*Path(p, name.toString()).let {
                        if(vm.sunlite.pathExistsFunction.apply(it)){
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
                        if(vm.sunlite.pathExistsFunction.apply(it)){
                            path = it
                        }
                    }
                }
            }
        }
        if(path == null){
            if(name.toString() == "sunlite" || (name.toString() == "stdlib" && this.name == "sunlite")){
                throw VMError("Could not load module '$name'!")
            }
            vm.runtimeError(VMExceptions.NO_MODULE,"Could not find module '$name'!")
            return null
        }
        val contents = if(vm.sunlite.isDirFunction.apply(path)) vm.sunlite.dirListFunction.apply(path) else listOf()
        return SLModule(name.toString(), path, contents.map { it.nameWithoutExtension }.none{ it == name.toString() }, contents.toMutableList())
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SLModule) return false

        if (name != other.name) return false

        return true
    }

    override fun hashCode(): Int {
        return name.hashCode()
    }

    override fun toString(): String {
        return "<module '$name'>"
    }
}