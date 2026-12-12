package io.heapy.gradletoktc.verify

import io.heapy.gradletoktc.runtime.digest
import okio.BufferedSource

internal data class ClassFile(val major: Int, val api: String?)

/**
 * Read the JVM linkage surface without loading a project's classes. Resolve constant-pool
 * indices before hashing so debug data, method bodies and pool ordering do not affect it.
 * Kotlin metadata, annotations and behavior need separate checks.
 */
internal fun BufferedSource.classFile(): ClassFile {
    fun u2() = readShort().toInt() and 0xffff
    fun u4() = readInt().toLong() and 0xffffffffL
    require(readInt() == 0xcafebabe.toInt()) { "Invalid JVM class file" }
    skip(2)
    val version = u2()
    val pool = arrayOfNulls<String>(u2())
    val refs = IntArray(pool.size)
    var index = 1
    while (index < pool.size) {
        when (val tag = readByte().toInt()) {
            1 -> pool[index] = readUtf8(u2().toLong())
            3, 4 -> pool[index] = readInt().toString()
            5, 6 -> {
                pool[index] = readLong().toString()
                index++ // long and double reserve the following slot
            }
            7, 8 -> refs[index] = u2() // Class and String each point at a UTF-8 entry
            9, 10, 11, 12, 17, 18 -> skip(4)
            15 -> skip(3)
            16, 19, 20 -> skip(2)
            else -> error("Unsupported JVM constant tag $tag")
        }
        index++
    }
    fun value(id: Int): String = if (id == 0) "" else requireNotNull(pool[refs[id].takeIf { it != 0 } ?: id])
    fun next() = value(u2())
    val access = u2()
    if (access and 0x0001 == 0) return ClassFile(version, null)
    val signatures = mutableListOf<String>()
    fun types() = List(u2()) { next() }.sorted()
    signatures += "class $access ${next()} ${next()} ${types()}"
    fun attributes(include: Boolean): List<String> {
        val included = mutableListOf<String>()
        repeat(u2()) {
            val name = next()
            val length = u4()
            if (!include) skip(length)
            else when (name) {
                "Signature", "ConstantValue" -> included += "$name=${next()}"
                "Exceptions", "PermittedSubclasses" -> included += "$name=${types()}"
                "MethodParameters" -> {
                    val parameters = List(readByte().toInt() and 255) { next() + ":" + u2() }
                    included += "$name=$parameters"
                }
                else -> skip(length)
            }
        }
        return included.sorted()
    }
    fun members(kind: String) {
        repeat(u2()) {
            val flags = u2()
            val name = next()
            val descriptor = next()
            val visible = flags and 0x0005 != 0 // ACC_PUBLIC | ACC_PROTECTED
            val attributes = attributes(visible)
            if (visible) signatures += "$kind $flags $name $descriptor $attributes"
        }
    }
    members("field")
    members("method")
    signatures += attributes(true)
    return ClassFile(version, signatures.sorted().joinToString("") { "${it.length}:$it" }.digest())
}
