module std::io;
use std::io::InputStream as InputStream;

interface InputStream {
    func read(): Byte?
}

interface OutputStream {
    func write(b: Byte)
}

class File {
    var path: String = "";

    init(p: String){
        this.path = p;
    }

    native func create(): Boolean
    native func createDir(recursive: Boolean): Boolean

    native func parent(): String

    native func exists(): Boolean
    native func isDir(): Boolean
    native func isFile(): Boolean
    native func list(): Array<String>
}

class FileInputStream implements InputStream {

    var file: File;
    var closed: Boolean = false;

    init(f: File){
        this.file = f;
        open(f);
    }

    override func read(): Byte? {
        return read0();
    }

    native func read0(): Byte?
    native func open()
    native func close()
}