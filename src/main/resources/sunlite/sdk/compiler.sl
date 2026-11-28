module sunlite::sdk::compiler;

class Compiler {
    static native func compileFile(file: String, paths: Array<String>): Array<String> | Array<Byte>
    static native func compile(source: String, paths: Array<String>): Array<String> | Array<Byte>
}