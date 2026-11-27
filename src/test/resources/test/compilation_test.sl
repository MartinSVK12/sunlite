import Compiler from sunlite::sdk::compiler;

val r := Compiler.compileFile("./hello.sl","./out/test",arrayOf(<String> "."));

if(r is Array){
    foreach(var err: String in (r as Array<String>)){
        print(err);
    }
} else if(r is Boolean){
    print("Compilation successful!");
}

val f := loadFile("./out/test/hello.slc");

f();