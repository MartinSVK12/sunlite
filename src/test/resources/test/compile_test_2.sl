import Compiler from sunlite::sdk::compiler;

val bytes := Compiler.compile("print(\"Hello, world!\");",arrayOf(<String> "."));

val f := load(bytes);

f();
