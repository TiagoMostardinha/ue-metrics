package pt.ulr.probe.core.run

import pt.ulr.probe.core.schema.Direction
import pt.ulr.probe.core.schema.TestSettings

/** Builds the iperf3 client arguments for one test (without the executable path). */
object IperfArgs {
    const val CONNECT_TIMEOUT_MS = 2000
    const val UL_SND_TIMEOUT_MS = 3000
    const val DL_RCV_TIMEOUT_MS = 4000

    fun build(s: TestSettings, dir: Direction, cellIp: String?, testId: String): List<String> {
        val args = mutableListOf(
            "-c", s.server,
            "-p", (if (dir == Direction.UL) s.ulPort else s.dlPort).toString(),
            "-4",
        )
        if (cellIp != null) args += listOf("-B", cellIp)
        args += listOf(
            "-t", (if (dir == Direction.UL) s.ulS else s.dlS).toString(),
            "-O", s.omitS.toString(),
            "-i", "1",
            "-P", s.streams.toString(),
            "-C", s.cc,
            "-J", "--json-stream",
            "--extra-data", testId,
            "--connect-timeout", CONNECT_TIMEOUT_MS.toString(),
        )
        args += if (dir == Direction.UL) {
            listOf("--get-server-output", "--snd-timeout", UL_SND_TIMEOUT_MS.toString())
        } else {
            listOf("-R", "--rcv-timeout", DL_RCV_TIMEOUT_MS.toString())
        }
        return args
    }

    /** Hard kill limit: test length + omit + 5 s, so a hang can never stall the walk. */
    fun hardLimitMs(s: TestSettings, dir: Direction): Long =
        ((if (dir == Direction.UL) s.ulS else s.dlS) + s.omitS + 5) * 1000L
}
