package id.fcas.tests

import id.fcas.core.MaiaInference
import java.io.File
import java.util.Base64

/** Line-based test adapter for the production Maia inference class. */
fun main(args: Array<String>) {
    MaiaInference(File(args.single())).use { model ->
        println("ready\t${model.channels}")
        val input = System.`in`.bufferedReader()
        val decoder = Base64.getDecoder()
        val encoder = Base64.getEncoder()
        input.lineSequence().forEach { line ->
            val request = line.split('\t', limit = 6)
            require(request.size == 6)
            val result = model.run(request[2].toInt(), decoder.decode(request[3]),
                decoder.decode(request[4]), decoder.decode(request[5]))
            println("result\t${request[0]}\t${request[1]}\t${encoder.encodeToString(result.moves)}\t${encoder.encodeToString(result.values)}")
        }
    }
}
