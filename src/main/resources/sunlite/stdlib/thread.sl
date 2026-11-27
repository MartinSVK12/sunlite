module std::thread;
use std::thread::ThreadState as ThreadState;

enum ThreadState {
    UNINITIALIZED,
    INITIALIZED,
    RUNNING,
    SUSPENDED,
    TERMINATED;
}

class Thread {
    native func getName(): String?
    native func getState(): ThreadState

    native func start(name: String, f: Function, launchArgs: Array<String>)
    native func stop()

    //native func yield(v: Any?): Tuple<Any?,Any?>
    //native func resume(v: Any?)

    static native func current(): Thread?
}