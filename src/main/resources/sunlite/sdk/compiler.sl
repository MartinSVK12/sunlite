module sunlite::sdk::compiler;

class Compiler {
    static native func compile(source: String, dest: String, paths: Array<String>): Array<String> | Boolean
}