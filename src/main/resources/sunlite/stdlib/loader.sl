module std::loader;

interface ClassLoader {
    func findClass(name: String): Class?
    //func loadModule(name: String, path: String): Function<Nil>?
}