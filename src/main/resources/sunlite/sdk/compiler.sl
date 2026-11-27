module sunlite::sdk::compiler;

class Compiler {
    static native func compileFile(source: String, dest: String, paths: Array<String>): Array<String> | Boolean
    static native func compile(source: String, paths: Array<String>): Array<String> | Array<Byte>
}