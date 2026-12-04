module std::io;
use std::io::InputStream as InputStream;
use std::io::OutputStream as OutputStream;
use std::io::Reader as Reader;
use std::io::Writer as Writer;
use std::io::File as File;

interface InputStream {
    func read(): Byte?
}

interface OutputStream {
    func write(b: Byte)
}

interface Reader {
    func read(): String?
    func readLine(): String?
    func readAllLines(): Array<String>
}

interface Writer {
    func write(s: String)
}

class File {
    var path: String = "";

    init(p: String){
        this.path = p;
    }

    native func create(): Boolean
    native func createDir(recursive: Boolean): Boolean
    native func delete(): Boolean
    native func move(dest: String): Boolean

    native func parent(): String?

    native func exists(): Boolean
    native func isDir(): Boolean
    native func isFile(): Boolean
    native func list(): Array<String>
}

class FileReader implements Reader {

    var file: File;
    var closed: Boolean = false;

    init(f: File){
        this.file = f;
        open(f);
    }

    func useAndClose(f: Function<FileReader, Nil>) {
        f(this);
        close();
    }

    override func read(): String? {
        if(this.closed) return nil;
        return read0();
    }

    override func readLine(): String? {
        if(this.closed) return nil;
        return readLine0();
    }

    override func readAllLines(): Array<String> {
        if(this.closed) return arrayOf(<String>);
        return readAllLines0();
    }

    native func read0(): String?
    native func readLine0(): String?
    native func readAllLines0(): Array<String>
    native func open(f: File)
    native func close()
}

class FileWriter implements Writer {

    var file: File;
    var closed: Boolean = false;

    init(f: File){
        this.file = f;
        open(f);
    }

    func useAndClose(f: Function<FileWriter, Nil>) {
        f(this);
        close();
    }

    override func write(s: String) {
        if(this.closed) return;
        write0(s);
    }

    native func write0(s: String)
    native func open(f: File)
    native func close()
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