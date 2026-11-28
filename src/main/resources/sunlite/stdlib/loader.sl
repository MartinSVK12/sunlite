module std::loader;

interface ClassLoader {
    func findClass(name: String): Class?
}