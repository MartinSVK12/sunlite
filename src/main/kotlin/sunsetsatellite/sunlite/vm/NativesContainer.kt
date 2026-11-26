package sunsetsatellite.sunlite.vm

interface NativesContainer {
    fun defineNative(function: SLNativeFunction)
    fun removeNative(name: String)
    fun getNatives(): Map<String, AnySLValue>
}