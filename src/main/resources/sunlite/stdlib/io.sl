module std::io;
use std::io::InputStream as InputStream;
use std::io::OutputStream as OutputStream;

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

    native func parent(): String?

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

    func useAndClose(f: Function<FileInputStream, Nil>) {
        f(this);
        close();
    }

    override func read(): Byte? {
        if(this.closed) return nil;
        return read0();
    }

    native func read0(): Byte?
    native func open(f: File)
    native func close()
}

class FileOutputStream implements OutputStream {

    var file: File;
    var closed: Boolean = false;

    init(f: File){
        this.file = f;
        open(f);
    }

    func useAndClose(f: Function<FileOutputStream, Nil>) {
        f(this);
        close();
    }

    override func write(b: Byte) {
        if(this.closed) return;
        write0();
    }

    native func write0(b: Byte)
    native func open(f: File)
    native func close()

}