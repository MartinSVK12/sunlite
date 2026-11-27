import Thread from std::thread;

val f := func(){
    print(Thread.current());
    print("Hello, world!");
};

val t := Thread();

print("Before thread start");
t.start("Thread 1",f,arrayOf(<String>));
print(Thread.current());
print("After thread start");